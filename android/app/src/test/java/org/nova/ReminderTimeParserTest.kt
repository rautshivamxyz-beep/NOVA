package org.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ReminderTimeParserTest {

    @Test
    fun relativeReminderTimeAddsTheRequestedDuration() {
        val before = System.currentTimeMillis()
        val result = ReminderTimeParser.parseReminderTime("in 2 minutes")
        val after = System.currentTimeMillis()

        val timestamp = result ?: error("Expected a parsed reminder time")
        assertTrue(timestamp >= before + 120_000L)
        assertTrue(timestamp <= after + 120_000L)
    }

    @Test
    fun reminderClockTimeCanExplicitlyTargetTomorrow() {
        val before = Calendar.getInstance()
        val result = ReminderTimeParser.parseReminderTime("tomorrow 9am")
        assertNotNull(result)

        val actual = Calendar.getInstance().apply { timeInMillis = result!! }
        val expected = Calendar.getInstance().apply {
            timeInMillis = before.timeInMillis
            add(Calendar.DAY_OF_YEAR, 1)
        }

        assertEquals(expected.get(Calendar.YEAR), actual.get(Calendar.YEAR))
        assertEquals(expected.get(Calendar.DAY_OF_YEAR), actual.get(Calendar.DAY_OF_YEAR))
        assertEquals(9, actual.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, actual.get(Calendar.MINUTE))
    }

    @Test
    fun scheduledBareClockTimeRemainsOnToday() {
        val before = Calendar.getInstance()
        val result = ReminderTimeParser.parseScheduledTime("6:30pm")
        assertNotNull(result)

        val actual = Calendar.getInstance().apply { timeInMillis = result!! }
        assertEquals(before.get(Calendar.YEAR), actual.get(Calendar.YEAR))
        assertEquals(before.get(Calendar.DAY_OF_YEAR), actual.get(Calendar.DAY_OF_YEAR))
        assertEquals(18, actual.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, actual.get(Calendar.MINUTE))
    }

    @Test
    fun scheduledRelativeTimeUsesReminderSemantics() {
        val before = System.currentTimeMillis()
        val result = ReminderTimeParser.parseScheduledTime("in 3 minutes")
        val after = System.currentTimeMillis()

        val timestamp = result ?: error("Expected a parsed scheduled-send time")
        assertTrue(timestamp >= before + 180_000L)
        assertTrue(timestamp <= after + 180_000L)
    }

    @Test
    fun invalidClockTimesAreRejected() {
        assertNull(ReminderTimeParser.parseReminderTime("25:30"))
        assertNull(ReminderTimeParser.parseScheduledTime("not a time"))
    }
}
