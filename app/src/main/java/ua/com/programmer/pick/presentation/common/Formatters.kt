package ua.com.programmer.pick.presentation.common

import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatWeightKg(kg: Double): String = DecimalFormat("0.###").format(kg)

/** Up to three decimals, none for a whole number: 2.5 kg must not read as 3. */
fun formatQuantity(value: Double): String = DecimalFormat("0.###").format(value)

fun formatDayTime(epochMs: Long): String =
    SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(epochMs))
