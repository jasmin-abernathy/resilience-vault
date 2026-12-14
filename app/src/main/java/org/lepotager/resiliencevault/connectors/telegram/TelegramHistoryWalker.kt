package org.lepotager.resiliencevault.connectors.telegram

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Adapter boundary for official TDLib getChatHistory(chatId, fromMessageId, offset=0,
 * limit, onlyLocal=false). Transport errors must throw, never masquerade as an empty page.
 * Payloads stay in memory for encrypted staging; do not log objects, identifiers or JSON.
 */
internal fun interface TelegramHistoryReader {
    suspend fun page(chatId: Long, fromMessageId: Long, limit: Int): List<TelegramHistoryMessage>
}

internal class TelegramHistoryMessage(val chatId: Long, val messageId: Long, val jsonUtf8: ByteArray) {
    override fun toString() = "TelegramHistoryMessage[redacted]"
}

internal data class TelegramHistorySummary(val messages: Int, val jsonBytes: Long)

/** Full, bounded traversal of explicitly chosen chats; NOT a point-in-time TDLib database snapshot.
 * The sink must write only inside an uncommitted encrypted archive transaction, and the caller
 * must discard that transaction on ANY error or cancellation. This does not export media files,
 * messages removed from the account, or secret chats from a separate Telegram client.
 */
internal class TelegramHistoryWalker(
    private val reader: TelegramHistoryReader,
    private val maxMessages: Int = 10_000,
    private val maxJsonBytes: Long = 1L * 1024 * 1024 * 1024,
) {
    init {
        require(maxMessages in 1..10_000)
        require(maxJsonBytes in 1..(1024L * 1024 * 1024))
    }

    suspend fun walk(selectedChatIds: List<Long>, sink: suspend (TelegramHistoryMessage) -> Unit): TelegramHistorySummary {
        require(selectedChatIds.size in 1..64 && selectedChatIds.none { it == 0L })
        require(selectedChatIds.toSet().size == selectedChatIds.size)
        var messages = 0
        var jsonBytes = 0L
        for (chat in selectedChatIds) {
            var cursor = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val page = reader.page(chat, cursor, 100)
                require(page.size <= 100)
                // A short non-empty page is NOT the end of a TDLib history.
                if (page.isEmpty()) break
                var previous = cursor
                var progress = false
                for ((index, message) in page.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    require(message.chatId == chat && message.messageId > 0L)
                    require(message.jsonUtf8.isNotEmpty() && message.jsonUtf8.size <= 8 * 1024 * 1024)
                    // Permit exactly one repeated boundary record as the first item of a new page.
                    // Never emit it again; all other IDs must strictly decrease.
                    if (index == 0 && cursor != 0L && message.messageId == cursor) continue
                    require(previous == 0L || message.messageId < previous)
                    require(messages < maxMessages && message.jsonUtf8.size.toLong() <= maxJsonBytes - jsonBytes)
                    sink(message)
                    messages++
                    jsonBytes += message.jsonUtf8.size
                    previous = message.messageId
                    progress = true
                }
                require(progress && previous > 0L) { "TDLib history cursor did not advance" }
                cursor = previous
            }
        }
        return TelegramHistorySummary(messages, jsonBytes)
    }
}
