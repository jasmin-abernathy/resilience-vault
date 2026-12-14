package org.lepotager.resiliencevault.connectors.telegram

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TelegramBridgeTest {
    @Test fun runtimeConfigurationNeverPrintsTheApiHashOrId() {
        val config = TelegramRuntimeConfig(123456, "synthetic-api-hash")
        assertTrue(config.isConfigured)
        assertFalse(config.toString().contains("123456"))
        assertFalse(config.toString().contains("synthetic-api-hash"))
    }

    @Test fun missingNativeRuntimeCannotPretendToRevokeSessionOrExport() = runTest {
        val bridge = UnavailableTelegramBridge()
        assertFalse(bridge.isNativeRuntimeAvailable)
        assertTrue(bridge.initialize(TelegramRuntimeConfig(123, "synthetic")) is TelegramBridgeState.Unavailable)
        assertTrue(runCatching { bridge.revokeLocalSession() }.isFailure)
        assertTrue(runCatching { bridge.exportNextBatch(null) }.isFailure)
    }
}
