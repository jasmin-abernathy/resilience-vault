package org.lepotager.resiliencevault.export

/** A persisted preference is not an armed background job or proof of a backup. */
enum class ExportInterval(val hours: Long) {
    MANUAL(0), EVERY_6_HOURS(6), DAILY(24), WEEKLY(168);

    companion object {
        fun parse(value: String?) = entries.firstOrNull { it.name == value } ?: MANUAL
    }
}

enum class ExportDueStatus { MANUAL, NOT_DUE, DUE, CLOCK_UNCERTAIN }

object ExportSchedule {
    fun status(interval: ExportInterval, lastCommittedUtcMs: Long?, nowUtcMs: Long): ExportDueStatus {
        if (interval == ExportInterval.MANUAL) return ExportDueStatus.MANUAL
        if (nowUtcMs <= 0 || (lastCommittedUtcMs != null &&
                    (lastCommittedUtcMs <= 0 || lastCommittedUtcMs > nowUtcMs))) {
            return ExportDueStatus.CLOCK_UNCERTAIN
        }
        if (lastCommittedUtcMs == null) return ExportDueStatus.DUE
        return if (nowUtcMs - lastCommittedUtcMs >= interval.hours * 3_600_000L)
            ExportDueStatus.DUE else ExportDueStatus.NOT_DUE
    }
}
