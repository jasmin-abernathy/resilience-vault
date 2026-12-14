package org.lepotager.resiliencevault.portable

import org.lepotager.resiliencevault.export.ExportDueStatus
import org.lepotager.resiliencevault.export.ExportInterval
import org.lepotager.resiliencevault.export.ExportSchedule

/** Local informational state only, not a receipt, recovery proof or authorization. */
internal enum class PortableAttemptStatus {
    UNCONFIRMED, FAILED, CLOCK_UNCERTAIN, NO_SOURCE, COPIED;
}

internal data class PortableAttempt(
    val status: PortableAttemptStatus,
    val startedUtcMs: Long?,
    val sourceRevision: Long,
) {
    init {
        require(sourceRevision >= 0)
        require(startedUtcMs == null || startedUtcMs > 0)
        require(startedUtcMs != null || status == PortableAttemptStatus.CLOCK_UNCERTAIN)
    }
}

internal enum class PortableRunDecision { NOT_DUE, CLOCK_UNCERTAIN, NO_SOURCE, EXPORT }

/** A source change invalidates the schedule's last success, not the clock rollback guard. */
internal fun portableRunDecision(interval: ExportInterval, manual: Boolean, hasSource: Boolean,
                                 lastCopyUtcMs: Long?, sameSelection: Boolean, nowUtcMs: Long): PortableRunDecision {
    if (!manual && interval == ExportInterval.MANUAL) return PortableRunDecision.NOT_DUE
    // A manual export also needs a plausible timestamp to construct its signed receipt.
    if (nowUtcMs <= 0 || (lastCopyUtcMs != null && (lastCopyUtcMs <= 0 || lastCopyUtcMs > nowUtcMs)))
        return PortableRunDecision.CLOCK_UNCERTAIN
    if (!manual && ExportSchedule.status(interval, lastCopyUtcMs.takeIf { sameSelection }, nowUtcMs)
        != ExportDueStatus.DUE) return PortableRunDecision.NOT_DUE
    return if (hasSource) PortableRunDecision.EXPORT else PortableRunDecision.NO_SOURCE
}
