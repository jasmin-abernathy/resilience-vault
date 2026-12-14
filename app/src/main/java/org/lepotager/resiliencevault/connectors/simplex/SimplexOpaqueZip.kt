package org.lepotager.resiliencevault.connectors.simplex

import java.io.InputStream
import java.io.PushbackInputStream

/** Validate and preserve the exact stream which will be encrypted, not a second provider read.
 * No parsing/extraction of potentially hostile nested ZIPs. Structural/authenticity and
 * restore validation remain the SimpleX client's responsibility, with user's passphrase.
 */
internal fun openCheckedSimplexZip(name: String, declaredSize: Long?, input: InputStream): InputStream {
    val stream = PushbackInputStream(input, 4)
    try {
        val prefix = ByteArray(4)
        var count = 0
        while (count < prefix.size) {
            val n = stream.read(prefix, count, prefix.size - count)
            if (n <= 0) break
            count += n
        }
        require(SimplexArchiveValidator.check(name, declaredSize, prefix.copyOf(count)) == null)
        stream.unread(prefix)
        return stream
    } catch (error: Exception) {
        try { stream.close() } catch (close: Exception) { error.addSuppressed(close) }
        throw error
    }
}
