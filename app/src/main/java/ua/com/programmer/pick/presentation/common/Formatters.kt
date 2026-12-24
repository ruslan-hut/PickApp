package ua.com.programmer.pick.presentation.common

import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatWeightKg(kg: Double): String = DecimalFormat("0.###").format(kg)

fun formatDayTime(epochMs: Long): String =
    SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(epochMs))
