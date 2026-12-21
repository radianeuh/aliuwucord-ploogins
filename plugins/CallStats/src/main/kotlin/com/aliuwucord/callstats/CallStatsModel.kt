package com.aliuwucord.callstats

import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil

data class CallRecord(
    val id: String,
    val start: Long,
    val end: Long?,
    val people: Int,
)

data class CallBin(
    val key: String,
    val short: String,
    val ms: Long,
)

data class CallStatsData(
    val name: String,
    val isGroup: Boolean,
    val totalMs: Long,
    val callCount: Int,
    val avgPerDayMs: Long,
    val avgCallMs: Long,
    val avgPeople: Double,
    val longestMs: Long,
    val longestDate: String,
    val firstDate: String,
    val monthly: Boolean,
    val bins: List<CallBin>,
    val ongoingMs: Long? = null,
    val ongoingStart: String? = null,
)

object CallStatsFormat {
    private const val DAY = 86_400_000L
    private const val DISCORD_EPOCH = 1_420_070_400_000L

    private val timestampPattern = Regex(
        """^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:?\d{2})?$""",
    )

    fun duration(ms: Long): String {
        var seconds = Math.round(ms.coerceAtLeast(0L) / 1000.0)
        if (seconds <= 0L) return "0s"

        val parts = ArrayList<String>(2)
        val units = arrayOf("d" to 86400L, "h" to 3600L, "m" to 60L, "s" to 1L)
        for ((suffix, size) in units) {
            if (seconds >= size) {
                parts.add("${seconds / size}$suffix")
                seconds %= size
            }
            if (parts.size == 2) break
        }
        return if (parts.isEmpty()) "0s" else parts.joinToString(" ")
    }

    fun date(ms: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))

    fun dayKey(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))

    fun monthKey(ms: Long): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date(ms))

    fun shortDay(ms: Long): String = SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(ms))

    fun snowflakeToMs(id: String): Long {
        val value = id.toLongOrNull() ?: return 0L
        return (value shr 22) + DISCORD_EPOCH
    }

    fun parseTimestamp(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        val match = timestampPattern.matchEntire(value.trim()) ?: return null
        val groups = match.groupValues

        val year = groups[1].toIntOrNull() ?: return null
        val month = groups[2].toIntOrNull() ?: return null
        val day = groups[3].toIntOrNull() ?: return null
        val hour = groups[4].toIntOrNull() ?: return null
        val minute = groups[5].toIntOrNull() ?: return null
        val second = groups[6].toIntOrNull() ?: return null

        val fraction = groups[7]
        val millis = if (fraction.isEmpty()) 0 else (fraction + "000").substring(0, 3).toIntOrNull() ?: 0

        val zone = groups[8]
        offsetMinutesOf(zone)?.let { offset ->
            val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(year, month - 1, day, hour, minute, second)
                set(Calendar.MILLISECOND, millis)
            }
            return calendar.timeInMillis - offset * 60_000L
        } ?: return null
    }

    private fun offsetMinutesOf(zone: String): Int? {
        if (zone.isEmpty() || zone == "Z") return 0
        val sign = if (zone[0] == '-') -1 else 1
        val digits = zone.substring(1).replace(":", "")
        if (digits.length != 4) return null
        val hours = digits.substring(0, 2).toIntOrNull() ?: return null
        val minutes = digits.substring(2, 4).toIntOrNull() ?: return null
        return sign * (hours * 60 + minutes)
    }

    fun dayCount(first: Long, now: Long): Int {
        return maxOf(1, ceil((now - first).toDouble() / DAY).toInt())
    }
}

object CallStatsCalculator {
    private const val DAY = 86_400_000L

    fun compute(
        name: String,
        isGroup: Boolean,
        raw: List<CallRecord>,
        now: Long = System.currentTimeMillis(),
    ): CallStatsData? {
        val completed = raw
            .filter { it.end != null && it.people >= 2 }
            .map {
                val duration = (it.end!! - it.start).coerceAtLeast(0L)
                CompletedCall(it.start, duration, it.people)
            }
            .sortedBy { it.start }

        val open = raw.filter { it.end == null && it.start > 0L }
        val ongoing = open.maxByOrNull { it.start }?.let { candidate ->
            val hasLaterCall = raw.any { it.id != candidate.id && it.start > candidate.start }
            if (hasLaterCall) null else OngoingCall(candidate.start,
                (now - candidate.start).coerceAtLeast(0L),
                candidate.people)
        }

        if (completed.isEmpty() && ongoing == null) return null

        val all = ArrayList<CompletedCall>(completed.size + if (ongoing == null) 0 else 1)
        all.addAll(completed)
        if (ongoing != null) all.add(CompletedCall(ongoing.start, ongoing.duration, ongoing.people))

        val total = all.sumOf { it.duration }
        val first = all.minOf { it.start }
        val days = CallStatsFormat.dayCount(first, now)
        val longest = all.maxByOrNull { it.duration }!!

        val firstCalendar = Calendar.getInstance().apply { timeInMillis = first }
        val nowCalendar = Calendar.getInstance().apply { timeInMillis = now }
        val months = 12 * (nowCalendar.get(Calendar.YEAR) - firstCalendar.get(Calendar.YEAR)) +
            nowCalendar.get(Calendar.MONTH) - firstCalendar.get(Calendar.MONTH) + 1
        val monthly = months >= 3

        val sums = HashMap<String, Long>()
        for (call in all) {
            var cursor = call.start
            val end = call.start + call.duration
            while (cursor < end) {
                val nextMidnight = Calendar.getInstance().apply {
                    timeInMillis = cursor
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                    add(Calendar.DAY_OF_MONTH, 1)
                }
                val stop = minOf(end, nextMidnight.timeInMillis)
                if (stop <= cursor) break
                val key = if (monthly) CallStatsFormat.monthKey(cursor) else CallStatsFormat.dayKey(cursor)
                sums[key] = (sums[key] ?: 0L) + (stop - cursor)
                cursor = stop
            }
        }

        val bins = ArrayList<CallBin>()
        val cursor = Calendar.getInstance().apply {
            timeInMillis = first
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (monthly) set(Calendar.DAY_OF_MONTH, 1)
        }
        while (cursor.timeInMillis <= now) {
            val time = cursor.timeInMillis
            val key = if (monthly) CallStatsFormat.monthKey(time) else CallStatsFormat.dayKey(time)
            val ms = sums[key] ?: 0L
            if (ms > 0L) {
                bins.add(
                    CallBin(
                        key = key,
                        short = if (monthly) key else CallStatsFormat.shortDay(time),
                        ms = ms,
                    ),
                )
            }
            if (monthly) cursor.add(Calendar.MONTH, 1) else cursor.add(Calendar.DAY_OF_MONTH, 1)
        }

        val peopleSource = all.filter { it.people >= 2 }
        return CallStatsData(
            name = name,
            isGroup = isGroup,
            totalMs = total,
            callCount = all.size,
            avgPerDayMs = total / days,
            avgCallMs = total / all.size,
            avgPeople = if (peopleSource.isEmpty()) 0.0 else peopleSource.sumOf { it.people }
                .toDouble() / peopleSource.size,
            longestMs = longest.duration,
            longestDate = CallStatsFormat.date(longest.start),
            firstDate = CallStatsFormat.date(first),
            monthly = monthly,
            bins = bins,
            ongoingMs = ongoing?.duration,
            ongoingStart = ongoing?.let { CallStatsFormat.date(it.start) },
        )
    }

    private data class CompletedCall(val start: Long, val duration: Long, val people: Int)

    private data class OngoingCall(val start: Long, val duration: Long, val people: Int)
}
