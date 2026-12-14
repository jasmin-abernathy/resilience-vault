package org.lepotager.resiliencevault.connectors.simplex

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class SimplexOpaqueZipTest {
    @Test fun validHeaderIsPreservedInExactStream() {
        val bytes = byteArrayOf(0x50, 0x4b, 3, 4, 7, 8)
        assertArrayEquals(bytes, openCheckedSimplexZip("source.zip", bytes.size.toLong(), bytes.inputStream()).use { it.readBytes() })
    }

    @Test fun invalidAndShortInputsFailClosedAndCloseSource() {
        for (bytes in listOf(byteArrayOf(0x50, 0x4b), byteArrayOf(1, 2, 3, 4, 5))) {
            var closed = false
            val input = object : ByteArrayInputStream(bytes) { override fun close() { closed = true } }
            assertTrue(runCatching { openCheckedSimplexZip("source.zip", null, input) }.isFailure)
            assertTrue(closed)
        }
    }
}
