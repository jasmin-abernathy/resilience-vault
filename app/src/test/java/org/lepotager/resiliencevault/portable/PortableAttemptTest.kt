package org.lepotager.resiliencevault.portable

import org.junit.Assert.*
import org.junit.Test
import org.lepotager.resiliencevault.export.ExportInterval

class PortableAttemptTest {
    private val now = 100_000_000L

    @Test fun changedSelectionIsDueButDoesNotBypassClockRollback() {
        assertEquals(PortableRunDecision.EXPORT,
            portableRunDecision(ExportInterval.DAILY, false, true, now - 1, false, now))
        assertEquals(PortableRunDecision.NOT_DUE,
            portableRunDecision(ExportInterval.DAILY, false, true, now - 1, true, now))
        assertEquals(PortableRunDecision.CLOCK_UNCERTAIN,
            portableRunDecision(ExportInterval.DAILY, false, true, now + 1, false, now))
    }

    @Test fun manualAndEmptySourceAreDistinctFromNotDue() {
        assertEquals(PortableRunDecision.NOT_DUE,
            portableRunDecision(ExportInterval.MANUAL, false, true, null, false, now))
        assertEquals(PortableRunDecision.EXPORT,
            portableRunDecision(ExportInterval.MANUAL, true, true, null, false, now))
        assertEquals(PortableRunDecision.NO_SOURCE,
            portableRunDecision(ExportInterval.MANUAL, true, false, null, false, now))
        assertEquals(PortableRunDecision.CLOCK_UNCERTAIN,
            portableRunDecision(ExportInterval.MANUAL, true, true, null, false, 0))
    }

    @Test fun startedAttemptIsNotAConfirmedCopyAndCanRetainItsSourceRevision() {
        val started = PortableAttempt(PortableAttemptStatus.UNCONFIRMED, now, 7)
        assertNotEquals(PortableAttemptStatus.COPIED, started.status)
        assertEquals(7L, started.copy(status = PortableAttemptStatus.FAILED).sourceRevision)
        assertTrue(runCatching { PortableAttempt(PortableAttemptStatus.COPIED, null, 7) }.isFailure)
        assertTrue(runCatching { PortableAttempt(PortableAttemptStatus.UNCONFIRMED, now, -1) }.isFailure)
        assertEquals(PortableAttemptStatus.CLOCK_UNCERTAIN,
            PortableAttempt(PortableAttemptStatus.CLOCK_UNCERTAIN, null, 7).status)
    }
}
