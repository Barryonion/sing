package com.sing.spike

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

/**
 * 本地每日提醒（M8）：固定时刻（默认 20:30, state 可调）系统通知。
 *
 * 实现: AlarmManager.setInexactAndAllowWhileIdle(RTC_WAKEUP) + 广播接收器
 * 发通知并排次日。刻意不用精确闹钟（Android 12+ 的 SCHEDULE_EXACT_ALARM
 * 需用户去设置页授权, 对「每天 20:30 练歌」级别的提醒 inexact 足够,
 * 免权限 dance）。开机重排（RECEIVE_BOOT_COMPLETED）。
 *
 * **manifest 无 INTERNET 权限**——纯离线 App 的隐私卖点（任务书铁律）。
 */
object Reminder {
    const val CHANNEL_ID = "daily_practice"
    const val ACTION_FIRE = "com.sing.spike.REMINDER_FIRE"
    const val ACTION_TEST = "com.sing.spike.REMINDER_TEST"
    private const val REQ_CODE = 2001

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID, "每日练习提醒", NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = "每天固定时刻提醒练歌" }
        nm.createNotificationChannel(ch)
    }

    /** 排下一个 hour:minute（已过则排明日）。 */
    fun schedule(context: Context) {
        val (h, m) = StateStore(context).reminderTime()
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, h)
            set(Calendar.MINUTE, m)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, pending(context))
        android.util.Log.i(PitchEngine.TAG,
            "EV,reminder_scheduled,%d,%s".format(System.nanoTime(), "%02d:%02d".format(h, m)))
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        am.cancel(pending(context))
    }

    private fun pending(context: Context): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).setAction(ACTION_FIRE)
        return PendingIntent.getBroadcast(
            context, REQ_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun notifyNow(context: Context, test: Boolean) {
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val text = if (test) "（测试）这是每日提醒的样子——每天此刻叫你练歌"
                   else "今天的 10 分钟练习还没做——测定/跟唱都在等你"
        val n = android.app.Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("歌霸")
            .setContentText(text)
            .setContentIntent(PendingIntent.getActivity(
                context, REQ_CODE,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .build()
        nm.notify(if (test) 2002 else 2001, n)
        android.util.Log.i(PitchEngine.TAG,
            "EV,reminder_notified,%d,%s".format(System.nanoTime(), if (test) "test" else "daily"))
    }
}

/** 定时/测试触发 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Reminder.ACTION_TEST -> Reminder.notifyNow(context, test = true)
            Reminder.ACTION_FIRE -> {
                Reminder.notifyNow(context, test = false)
                Reminder.schedule(context) // 排次日
            }
        }
    }
}

/** 开机重排（闹钟不跨重启存活） */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Reminder.schedule(context)
        }
    }
}
