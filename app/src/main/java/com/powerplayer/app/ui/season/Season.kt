package com.powerplayer.app.ui.season

import java.util.Calendar
import java.util.TimeZone

/** The four seasons of the season backgrounds, each with six themes (see [SeasonScenes]). */
enum class Season {
    WINTER, SUMMER, MONSOON, POST_MONSOON;

    companion object {
        const val THEMES = 6

        /** Dec–Feb winter, Mar–May summer, Jun–Sep monsoon, Oct–Nov post-monsoon. */
        fun of(calendar: Calendar): Season = when (calendar.get(Calendar.MONTH)) {
            Calendar.DECEMBER, Calendar.JANUARY, Calendar.FEBRUARY -> WINTER
            Calendar.MARCH, Calendar.APRIL, Calendar.MAY -> SUMMER
            Calendar.JUNE, Calendar.JULY, Calendar.AUGUST, Calendar.SEPTEMBER -> MONSOON
            else -> POST_MONSOON
        }

        /**
         * The day's random theme (0–5). Days come in rounds of six, each round a new shuffle, so
         * every theme gets its turn and the same one never shows two days running.
         */
        fun themeOf(timeMs: Long, zone: TimeZone = TimeZone.getDefault()): Int {
            val day = Math.floorDiv(timeMs + zone.getOffset(timeMs), 86_400_000L)
            val round = Math.floorDiv(day, THEMES.toLong())
            val now = shuffled(round)
            if (shuffled(round - 1)[THEMES - 1] == now[0]) { val x = now[0]; now[0] = now[1]; now[1] = x }
            return now[Math.floorMod(day, THEMES.toLong()).toInt()]
        }

        private fun shuffled(round: Long): IntArray {
            val r = SeasonRandom((round * 7919 + 13).toInt())
            val a = IntArray(THEMES) { it }
            for (i in THEMES - 1 downTo 1) {
                val j = (r.next() * (i + 1)).toInt()
                val x = a[i]; a[i] = a[j]; a[j] = x
            }
            return a
        }
    }
}

/** Small seeded random: the same seed always places the same stars, drops and leaves. */
internal class SeasonRandom(private var a: Int) {
    fun next(): Double {
        a += 0x6D2B79F5
        var t = (a xor (a ushr 15)) * (1 or a)
        t = (t + (t xor (t ushr 7)) * (61 or t)) xor t
        return ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL) / 4294967296.0
    }
}
