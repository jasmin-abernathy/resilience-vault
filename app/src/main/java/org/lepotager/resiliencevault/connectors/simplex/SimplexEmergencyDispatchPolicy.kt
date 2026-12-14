package org.lepotager.resiliencevault.connectors.simplex

import org.lepotager.resiliencevault.panic.PanicPhase
import org.lepotager.resiliencevault.panic.PanicStoreReadResult

/** The durable vault state, not an ephemeral UI label, establishes the ordering.
 * This is necessary, not sufficient: the only caller is the explicit button,
 * and the fork independently checks its locally armed, single-use permission.
 */
internal object SimplexEmergencyDispatchPolicy {
    fun destructionAttested(read: PanicStoreReadResult): Boolean =
        read is PanicStoreReadResult.Ready && phaseAdmissible(read.state.phase)

    fun phaseAdmissible(phase: PanicPhase): Boolean =
        phase == PanicPhase.POST_PENDING || phase == PanicPhase.COMPLETE
}
