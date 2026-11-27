package com.sing.spike

import java.time.LocalDate

/**
 * M8 极简 streak 记账（纯 Kotlin，无 android 依赖——宿主机可单测）。
 *
 * 规则: 完成任一练习即记当日; 当日重复完成不重复计; 与上次完成日相邻
 * (差 1 天)则 current+1, 否则重置为 1; best 取历史最大。
 */
data class StreakState(
    val current: Int,
    val best: Int,
    val lastCompletedDay: LocalDate?,
)

object Streak {
    fun initial(): StreakState = StreakState(0, 0, null)

    /** 完成日记账。同日重复调用幂等（返回原状态）。 */
    fun onCompleted(s: StreakState, day: LocalDate): StreakState {
        if (s.lastCompletedDay == day) return s
        val cur = if (s.lastCompletedDay == day.minusDays(1)) s.current + 1 else 1
        return StreakState(cur, maxOf(cur, s.best), day)
    }

    fun isCompletedToday(s: StreakState, day: LocalDate): Boolean = s.lastCompletedDay == day
}
