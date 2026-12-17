package app.yourneeds.foliocue

import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ActivityCalendarTest {
    @Test fun everyDayKeepsItsColumnAndRoundTripsAtUnevenWidths() {
        for (year in listOf(2024, 2025, 2026, 2028)) {
            val end = LocalDate.of(year, 12, 31)
            for (width in listOf(189, 247, 301, 471, 635, 811, 1439)) {
                val grid = DayGrid(end, left = 43, top = 26, width = width, rowHeight = 23)
                for (day in 1..end.dayOfYear) {
                    val date = end.withDayOfYear(day)
                    val x = grid.centerX(date.dayOfMonth)
                    val y = grid.centerY(date.monthValue)
                    assertEquals(date, grid.dateAt(x, y))
                    assertEquals(date, grid.dateAt(x - 1, y + 1))
                }
            }
        }
    }

    @Test fun emptyCellsLabelsAndFutureDatesCannotOpenAnotherMonth() {
        val grid = DayGrid(LocalDate.of(2026, 8, 3), 24, 21, 286, 21)
        fun tap(month: Int, day: Int) = grid.dateAt(grid.centerX(day), grid.centerY(month))
        assertEquals(LocalDate.of(2026, 1, 1), grid.dateAt(24, 21))
        assertEquals(LocalDate.of(2026, 8, 3), tap(8, 3))
        assertNull(tap(2, 29))
        assertNull(tap(4, 31))
        assertNull(tap(8, 4))
        assertNull(tap(9, 1))
        assertNull(grid.dateAt(23, 21))
        assertNull(grid.dateAt(24, 20))
        assertNull(grid.dateAt(310, 21))
    }

    @Test fun visibleCalendarAndSummaryHaveTheSameActiveDays() {
        val today = LocalDate.of(2026, 7, 1)
        val data = JSONObject().put("days", JSONObject().put("2025-12-31", 1_000_000)
            .put("2026-01-01", 1).put("2026-04-15", 60_000).put("2026-07-01", 90_000)
            .put("2026-07-02", 300_000))
        for (threshold in listOf(1L, 60_000L)) {
            val recap = listeningRecap(listeningSummary(data, today, threshold), ListeningPeriod.YEAR, today, today)
            assertEquals(3, recap.dailyMillis.size)
            assertEquals(recap.activeDays, recap.dailyMillis.values.count { activityShade(it, threshold) > 0 })
            assertEquals(recap.total, recap.dailyMillis.values.sum())
        }
    }

    @Test fun durationTiersRemainStableEvenForVeryLongSessions() {
        assertEquals(0, activityShade(0L, 1L))
        assertEquals(1, activityShade(1L, 1L))
        assertEquals(listOf(1, 2, 2, 3, 3, 4, 4, 5, 5),
            listOf(29, 30, 59, 60, 119, 120, 239, 240, 1440).map { activityShade(it * 60_000L, 1L) })
    }
}
