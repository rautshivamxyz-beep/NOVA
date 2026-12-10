package org.nova

/**
 * Converts reminder and scheduled-send time phrases into epoch milliseconds.
 *
 * Reminder times roll a past clock time to tomorrow. Scheduled sends deliberately
 * keep a bare clock time on today so the caller can report that it has passed.
 */
internal object ReminderTimeParser {

fun parseReminderTime(s: String): Long? {
    val now = java.util.Calendar.getInstance()
    val t = s.trim().lowercase()
    // "in 20 minutes" / "in 3 hours" / "in 45 sec"
    Regex("(?i)^(?:in\\s+)?(\\d+)\\s*(sec|secs|second|seconds|min|mins|minute|minutes|hour|hours|hr|hrs)\\b").find(t)?.let { mm ->
        val n = mm.groupValues[1].toLongOrNull() ?: return null
        val unit = mm.groupValues[2]
        val ms = when {
            unit.startsWith("sec") -> n * 1000L
            unit.startsWith("min") -> n * 60_000L
            else -> n * 3_600_000L
        }
        return now.timeInMillis + ms
    }
    // "6pm", "18:30", "9 am", "tomorrow 10am"
    val tomorrow = t.contains("tomorrow")
    val tm = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").find(t.replace("tomorrow", "")) ?: return null
    var hour = tm.groupValues[1].toIntOrNull() ?: return null
    val minute = tm.groupValues[2].toIntOrNull() ?: 0
    val ampm = tm.groupValues[3]
    if (ampm == "pm" && hour < 12) hour += 12
    if (ampm == "am" && hour == 12) hour = 0
    if (hour > 23) return null
    val cal = java.util.Calendar.getInstance()
    cal.set(java.util.Calendar.HOUR_OF_DAY, hour)
    cal.set(java.util.Calendar.MINUTE, minute)
    cal.set(java.util.Calendar.SECOND, 0)
    if (tomorrow) cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
    else if (cal.timeInMillis <= now.timeInMillis) cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
    return cal.timeInMillis
}

fun parseScheduledTime(s: String): Long? {
    val t = s.trim().lowercase()
    if (t.startsWith("in ") || t.contains("tomorrow")) return parseReminderTime(t)
    val tm = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").find(t) ?: return null
    var hour = tm.groupValues[1].toIntOrNull() ?: return null
    val minute = tm.groupValues[2].toIntOrNull() ?: 0
    val ampm = tm.groupValues[3]
    if (ampm == "pm" && hour < 12) hour += 12
    if (ampm == "am" && hour == 12) hour = 0
    if (hour > 23) return null
    val cal = java.util.Calendar.getInstance()
    cal.set(java.util.Calendar.HOUR_OF_DAY, hour)
    cal.set(java.util.Calendar.MINUTE, minute)
    cal.set(java.util.Calendar.SECOND, 0)
    return cal.timeInMillis
}
}
