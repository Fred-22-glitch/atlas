package com.alfredo.atlas.core

import java.time.Instant
import java.time.ZoneId

data class TimeSlot(
    val hourOfDay: Int,
    val dayOfWeek: Int
)

object TimeSlotHelper {
    fun fromEpochMillis(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): TimeSlot {
        val zoned = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
        return TimeSlot(
            hourOfDay = zoned.hour,
            dayOfWeek = zoned.dayOfWeek.value // 1 (segunda) a 7 (domingo)
        )
    }
}
