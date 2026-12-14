package org.lepotager.resiliencevault.connectors.telegram

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class TelegramHistoryWalkerTest {
    private fun message(chat: Long, id: Long) = TelegramHistoryMessage(chat, id, "{}".toByteArray())

    @Test fun shortPagesAndBoundaryDuplicateDoNotSkipOrRepeatMessages() = runTest {
        val requested = mutableListOf<Pair<Long, Long>>()
        val walker = TelegramHistoryWalker(TelegramHistoryReader { chat, cursor, limit ->
            assertEquals(100, limit)
            requested += chat to cursor
            when (cursor) {
                0L -> listOf(message(chat, 7))
                7L -> listOf(message(chat, 7), message(chat, 4))
                4L -> listOf(message(chat, 3))
                else -> emptyList()
            }
        })
        val received = mutableListOf<Pair<Long, Long>>()
        val summary = walker.walk(listOf(-10L, 20L)) { received += it.chatId to it.messageId }
        assertEquals(6, summary.messages)
        assertEquals(12L, summary.jsonBytes)
        assertEquals(listOf(-10L, 20L).flatMap { chat -> listOf(7L,4L,3L).map { chat to it } }, received)
        assertEquals(8, requested.size)
    }

    @Test fun wrongChatNonDescendingOrStalledCursorRejectsTheAttempt() = runTest {
        val wrong = TelegramHistoryWalker(TelegramHistoryReader { _, _, _ -> listOf(message(99, 1)) })
        var emitted = false
        assertTrue(runCatching { wrong.walk(listOf(1L)) { emitted = true } }.isFailure)
        assertFalse(emitted)
        val disorder = TelegramHistoryWalker(TelegramHistoryReader { chat, _, _ -> listOf(message(chat, 1), message(chat, 2)) })
        assertTrue(runCatching { disorder.walk(listOf(1L)) {} }.isFailure)
        val stall = TelegramHistoryWalker(TelegramHistoryReader { chat, _, _ -> listOf(message(chat, 1)) })
        assertTrue(runCatching { stall.walk(listOf(1L)) {} }.isFailure)
    }

    @Test fun explicitSelectionAndBoundedExportAreRequired() = runTest {
        var calls = 0
        val walker = TelegramHistoryWalker(TelegramHistoryReader { chat, _, _ ->
            calls++
            listOf(message(chat, 2), message(chat, 1))
        }, maxMessages = 1)
        assertTrue(runCatching { walker.walk(emptyList()) {} }.isFailure)
        assertTrue(runCatching { walker.walk(listOf(1L, 1L)) {} }.isFailure)
        assertEquals(0, calls)
        assertTrue(runCatching { walker.walk(listOf(1L)) {} }.isFailure)
        val bounded = TelegramHistoryWalker(TelegramHistoryReader { chat, _, _ ->
            listOf(message(chat, 1))
        }, maxJsonBytes = 1)
        var emitted = false
        assertTrue(runCatching { bounded.walk(listOf(1L)) { emitted = true } }.isFailure)
        assertFalse(emitted)
    }

    @Test fun transportFailureOrCancellationNeverBecomesEndOfHistory() = runTest {
        val failure = CancellationException("test")
        val cancelled = TelegramHistoryWalker(TelegramHistoryReader { _, _, _ -> throw failure })
        assertSame(failure, runCatching { cancelled.walk(listOf(1L)) {} }.exceptionOrNull())
        val broken = TelegramHistoryWalker(TelegramHistoryReader { _, _, _ -> error("synthetic transport error") })
        assertTrue(runCatching { broken.walk(listOf(1L)) {} }.isFailure)
    }

    @Test fun historyIsOnlyAllowedWhenTdlibExplicitlyReportsReady() {
        assertTrue(TelegramAuthorizationStatus.fromTdlibType("authorizationStateReady").historyAllowed)
        for (state in listOf(null, "authorizationStateWaitCode", "authorizationStateWaitPassword",
            "authorizationStateLoggingOut", "authorizationStateClosed", "authorizationStateNewFuture")) {
            assertFalse(TelegramAuthorizationStatus.fromTdlibType(state).historyAllowed)
        }
        assertEquals(TelegramAuthorizationStatus.UNSUPPORTED, TelegramAuthorizationStatus.fromTdlibType("unknown"))
        assertFalse(message(777, 888).toString().contains("777"))
    }
}
