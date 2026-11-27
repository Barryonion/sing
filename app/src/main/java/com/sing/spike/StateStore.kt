package com.sing.spike

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

/**
 * M8 本地 state（app 私有目录 JSON，无服务端无网络）。
 *
 * 结构:
 * {
 *   "profile":  { rangeLowMidi, rangeHighMidi, avgAbsCents, hitRate, level, assessedAt },
 *   "streak":   { current, best, lastCompletedDay },
 *   "reminder": { hour, minute },
 *   "history":  [ { day, type, avgAbsCents, hitRate, notes } ]
 * }
 *
 * 音频永不入 state——只存聚合指标（方案 §4.3 铁律）。
 * 记账逻辑（连日/断日/幂等）在 core.Streak，本类只做持久化与换算。
 */
class StateStore(context: Context) {
    private val file = File(context.filesDir, "state.json")

    fun read(): JSONObject =
        if (file.exists()) runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        else JSONObject()

    private fun update(mutate: (JSONObject) -> Unit) {
        val root = read()
        mutate(root)
        File(file.parentFile, file.name + ".tmp").let { tmp ->
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(root.toString())
                tmp.delete()
            }
        }
    }

    // ---------- profile ----------

    data class Profile(
        val rangeLowMidi: Int,
        val rangeHighMidi: Int,
        val avgAbsCents: Double,
        val hitRate: Double,
        val level: Int,
        val assessedAtIso: String,
    )

    fun profile(): Profile? {
        val p = read().optJSONObject("profile") ?: return null
        return Profile(
            p.getInt("rangeLowMidi"), p.getInt("rangeHighMidi"),
            p.getDouble("avgAbsCents"), p.getDouble("hitRate"),
            p.getInt("level"), p.getString("assessedAt"),
        )
    }

    fun saveProfile(p: Profile) = update { root ->
        root.put("profile", JSONObject()
            .put("rangeLowMidi", p.rangeLowMidi)
            .put("rangeHighMidi", p.rangeHighMidi)
            .put("avgAbsCents", p.avgAbsCents)
            .put("hitRate", p.hitRate)
            .put("level", p.level)
            .put("assessedAt", p.assessedAtIso))
    }

    /** 练习期望音域: 有画像取画像舒适带, 无画像给默认男声中音区 A2-A4。 */
    fun practiceRange(): Pair<Int, Int> {
        val p = profile() ?: return 45 to 69
        return p.rangeLowMidi to p.rangeHighMidi
    }

    // ---------- streak ----------

    fun streak(): StreakState {
        val s = read().optJSONObject("streak") ?: return Streak.initial()
        val day = runCatching { LocalDate.parse(s.getString("lastCompletedDay")) }.getOrNull()
        return StreakState(s.getInt("current"), s.getInt("best"), day)
    }

    /** 完成任一练习即记当日（core.Streak 记账, 同日幂等）。 */
    fun markToday(day: LocalDate = LocalDate.now()): StreakState {
        val next = Streak.onCompleted(streak(), day)
        update { root ->
            root.put("streak", JSONObject()
                .put("current", next.current)
                .put("best", next.best)
                .put("lastCompletedDay", day.toString()))
        }
        return next
    }

    // ---------- history ----------

    fun addHistory(type: String, avgAbsCents: Double, hitRate: Double, notes: Int, day: LocalDate = LocalDate.now()) =
        update { root ->
            val arr = root.optJSONArray("history") ?: JSONArray()
            arr.put(JSONObject()
                .put("day", day.toString())
                .put("type", type)
                .put("avgAbsCents", avgAbsCents)
                .put("hitRate", hitRate)
                .put("notes", notes))
            root.put("history", arr)
        }

    // ---------- reminder ----------

    fun reminderTime(): Pair<Int, Int> {
        val r = read().optJSONObject("reminder") ?: return DEFAULT_REMINDER
        return r.getInt("hour") to r.getInt("minute")
    }

    fun setReminderTime(hour: Int, minute: Int) = update { root ->
        root.put("reminder", JSONObject().put("hour", hour).put("minute", minute))
    }

    companion object {
        /** 默认 20:30（对齐面霸 nudge 习惯） */
        val DEFAULT_REMINDER = 20 to 30
    }
}
