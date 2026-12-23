package kotlin

import java.math.BigDecimal

fun Float.toBigDecimal(): BigDecimal = BigDecimal(toString())
fun Double.toBigDecimal(): BigDecimal = BigDecimal(this)
fun Int.toBigDecimal(): BigDecimal = BigDecimal(this)
fun Long.toBigDecimal(): BigDecimal = BigDecimal(this)
