package org.lepotager.resiliencevault.connectors.simplex

import org.junit.Assert.assertEquals
import org.junit.Test
import org.lepotager.resiliencevault.panic.PanicPhase

class SimplexEmergencyDispatchPolicyTest {
    @Test fun refusesAllPhasesBeforeVerifiedDestructionAndLegacyUnverified() {
        PanicPhase.entries.forEach {
            assertEquals(it == PanicPhase.POST_PENDING || it == PanicPhase.COMPLETE,
                SimplexEmergencyDispatchPolicy.phaseAdmissible(it))
        }
    }
}
