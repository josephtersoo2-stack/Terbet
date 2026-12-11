package com.terbet.strategy.target

import com.terbet.core.database.TargetEntity
import com.terbet.core.model.TargetTimeframe
import java.util.Calendar
import java.util.TimeZone

data class TimeframeBounds(
    val startMs: Long,
    val endMs: Long
)

/**
 * Aligns Daily, Weekly, and Monthly target windows strictly to West Africa Time (Africa/Lagos, UTC+1)
 * using java.util.Calendar for full Android API 24+ compatibility without coreLibraryDesugaring.
 */
object TargetTimeframeHelper {
    val WAT_TIME_ZONE: TimeZone = TimeZone.getTimeZone("Africa/Lagos")

    fun boundsFor(
        timeframe: TargetTimeframe,
        referenceEpochMs: Long = System.currentTimeMillis()
    ): TimeframeBounds {
        val cal = Calendar.getInstance(WAT_TIME_ZONE).apply {
            firstDayOfWeek = Calendar.MONDAY
            timeInMillis = referenceEpochMs
        }

        return when (timeframe) {
            TargetTimeframe.DAILY -> {
                val start = (cal.clone() as Calendar).apply {
                    setToStartOfDay()
                }.timeInMillis
                val end = (cal.clone() as Calendar).apply {
                    setToEndOfDay()
                }.timeInMillis
                TimeframeBounds(start, end)
            }

            TargetTimeframe.WEEKLY -> {
                val startCal = (cal.clone() as Calendar).apply {
                    firstDayOfWeek = Calendar.MONDAY
                    val dow = get(Calendar.DAY_OF_WEEK)
                    val diffFromMonday = when (dow) {
                        Calendar.SUNDAY -> -6
                        else -> Calendar.MONDAY - dow
                    }
                    add(Calendar.DAY_OF_MONTH, diffFromMonday)
                    setToStartOfDay()
                }
                val endCal = (startCal.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_MONTH, 6)
                    setToEndOfDay()
                }
                TimeframeBounds(startCal.timeInMillis, endCal.timeInMillis)
            }

            TargetTimeframe.MONTHLY -> {
                val startCal = (cal.clone() as Calendar).apply {
                    set(Calendar.DAY_OF_MONTH, 1)
                    setToStartOfDay()
                }
                val endCal = (startCal.clone() as Calendar).apply {
                    set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                    setToEndOfDay()
                }
                TimeframeBounds(startCal.timeInMillis, endCal.timeInMillis)
            }
        }
    }

    fun dayBoundsWat(year: Int, monthZeroBased: Int, dayOfMonth: Int): TimeframeBounds {
        val startCal = Calendar.getInstance(WAT_TIME_ZONE).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, dayOfMonth)
            setToStartOfDay()
        }
        val endCal = (startCal.clone() as Calendar).apply {
            setToEndOfDay()
        }
        return TimeframeBounds(startCal.timeInMillis, endCal.timeInMillis)
    }

    fun isExpired(target: TargetEntity, nowMs: Long = System.currentTimeMillis()): Boolean {
        return nowMs > target.endTime
    }

    private fun Calendar.setToStartOfDay() {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    private fun Calendar.setToEndOfDay() {
        set(Calendar.HOUR_OF_DAY, 23)
        set(Calendar.MINUTE, 59)
        set(Calendar.SECOND, 59)
        set(Calendar.MILLISECOND, 999)
    }
}
