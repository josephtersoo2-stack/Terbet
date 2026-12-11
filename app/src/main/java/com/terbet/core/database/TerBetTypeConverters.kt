package com.terbet.core.database

import androidx.room.TypeConverter
import com.terbet.core.model.MoneyMath
import java.math.BigDecimal

class TerBetTypeConverters {
    @TypeConverter
    fun fromBigDecimal(value: BigDecimal?): Double? =
        value?.setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)?.toDouble()

    @TypeConverter
    fun toBigDecimal(value: Double?): BigDecimal? =
        value?.let { BigDecimal.valueOf(it).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING) }
}
