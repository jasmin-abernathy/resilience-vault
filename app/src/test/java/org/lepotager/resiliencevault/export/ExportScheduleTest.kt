package org.lepotager.resiliencevault.export

import org.junit.Assert.*
import org.junit.Test

class ExportScheduleTest {
    @Test fun defaultAndUnknownAreManual() {
        assertEquals(ExportInterval.MANUAL, ExportInterval.parse(null))
        assertEquals(ExportInterval.MANUAL, ExportInterval.parse("unknown"))
        assertEquals(ExportDueStatus.MANUAL, ExportSchedule.status(ExportInterval.MANUAL, null, 100))
    }

    @Test fun dueUsesOnlyCommittedTimeAndBlocksRollback() {
        val now = 100_000_000L
        assertEquals(ExportDueStatus.DUE, ExportSchedule.status(ExportInterval.DAILY, null, now))
        assertEquals(ExportDueStatus.DUE, ExportSchedule.status(ExportInterval.DAILY, now - 86_400_000, now))
        assertEquals(ExportDueStatus.NOT_DUE, ExportSchedule.status(ExportInterval.DAILY, now - 86_399_999, now))
        assertEquals(ExportDueStatus.CLOCK_UNCERTAIN, ExportSchedule.status(ExportInterval.DAILY, now + 1, now))
        assertEquals(ExportDueStatus.CLOCK_UNCERTAIN, ExportSchedule.status(ExportInterval.DAILY, null, 0))
    }
}
