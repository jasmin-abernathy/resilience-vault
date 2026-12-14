package org.lepotager.resiliencevault.portable

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.portableDataStore by preferencesDataStore("portable_backup_v1")

/** Public enrollment data only; private recovery key is deliberately absent from this API. */
internal class PortableBackupSettings(private val context: Context) {
    private object Keys {
        val publicKey = stringPreferencesKey("public_key")
        val recoveryRole = booleanPreferencesKey("recovery_role")
        val armed = booleanPreferencesKey("armed")
        val recipient = stringPreferencesKey("recipient_fingerprint")
        val signer = stringPreferencesKey("signer_fingerprint")
        val destination = stringPreferencesKey("destination_tree")
        val revision = longPreferencesKey("enrollment_revision")
        val lastCopy = longPreferencesKey("last_copy_utc")
        val lastSourceRevision = longPreferencesKey("last_source_revision")
        val lastSnapshot = stringPreferencesKey("last_snapshot")
        val attemptStatus = stringPreferencesKey("attempt_status")
        val attemptStarted = longPreferencesKey("attempt_started_utc")
        val attemptSourceRevision = longPreferencesKey("attempt_source_revision")
    }

    internal class Enrollment(
        val publicKey: ByteArray, val recipientFingerprint: String, val signerFingerprint: String,
        val destination: Uri, val revision: Long, val lastCopyUtcMs: Long?,
        val lastSourceRevision: Long?, val lastSnapshotId: String?, val armed: Boolean,
        val attempt: PortableAttempt?,
    ) {
        fun recipient() = PortableRecoveryArchive.Recipient.parse(publicKey, recipientFingerprint)
        override fun toString() = "PortableEnrollment[redacted]"
    }

    fun observe() = context.portableDataStore.data.map(::decode)
    suspend fun read(): Enrollment? = observe().first()

    private fun decode(p: Preferences): Enrollment? {
        val key = p[Keys.publicKey] ?: return null
        // Bound encoded bytes before Base64 allocation, secret keys refused on each open.
        require(key.length <= PortableRecoveryArchive.MAX_KEYSET_BYTES * 2)
        val enrollment = Enrollment(Base64.decode(key, Base64.NO_WRAP),
            checkNotNull(p[Keys.recipient]), checkNotNull(p[Keys.signer]),
            Uri.parse(checkNotNull(p[Keys.destination])), checkNotNull(p[Keys.revision]),
            p[Keys.lastCopy], p[Keys.lastSourceRevision], p[Keys.lastSnapshot], p[Keys.armed] == true,
            p[Keys.attemptStatus]?.let { status ->
                PortableAttempt(PortableAttemptStatus.valueOf(status), p[Keys.attemptStarted],
                    checkNotNull(p[Keys.attemptSourceRevision]))
            })
        enrollment.recipient()
        enrollment.signerFingerprint.idBytes()
        require(enrollment.destination.scheme == "content")
        return enrollment
    }

    /** Must run only after explicit user-selected destination and independently checked public key
     * and signer fingerprint. Callers serialize with the portable runner and shared EXPORT lease.
     */
    suspend fun enroll(publicKey: ByteArray, expectedRecipient: String, signerFingerprint: String, destination: Uri) {
        PortableRecoveryArchive.Recipient.parse(publicKey, expectedRecipient)
        signerFingerprint.idBytes()
        require(destination.scheme == "content")
        require(context.contentResolver.persistedUriPermissions.any {
            it.uri == destination && it.isReadPermission && it.isWritePermission
        })
        context.portableDataStore.edit {
            check(it[Keys.recoveryRole] != true) { "Recovery installation cannot become exporter" }
            it[Keys.publicKey] = Base64.encodeToString(publicKey, Base64.NO_WRAP)
            it[Keys.recipient] = expectedRecipient
            it[Keys.signer] = signerFingerprint
            it[Keys.destination] = destination.toString()
            it[Keys.armed] = false
            it[Keys.revision] = Math.addExact(it[Keys.revision] ?: 0L, 1L)
            it.remove(Keys.lastCopy); it.remove(Keys.lastSourceRevision); it.remove(Keys.lastSnapshot)
            it.remove(Keys.attemptStatus); it.remove(Keys.attemptStarted); it.remove(Keys.attemptSourceRevision)
        }
    }

    suspend fun confirmSigner(expectedRevision: Long, verifiedFingerprint: String) {
        verifiedFingerprint.idBytes()
        context.portableDataStore.edit {
            check(it[Keys.revision] == expectedRevision && it[Keys.signer] == verifiedFingerprint)
            it[Keys.armed] = true
        }
    }

    /** Start before provider/engine I/O; a killed process leaves UNCONFIRMED rather than success.
     * All writes are serialized by the runner, under its shared EXPORT lease.
     */
    suspend fun recordAttempt(expectedRevision: Long, attempt: PortableAttempt) {
        require(attempt.status != PortableAttemptStatus.COPIED)
        context.portableDataStore.edit {
            check(it[Keys.armed] == true && it[Keys.revision] == expectedRevision)
            it[Keys.attemptStatus] = attempt.status.name
            it[Keys.attemptSourceRevision] = attempt.sourceRevision
            if (attempt.startedUtcMs == null) it.remove(Keys.attemptStarted)
            else it[Keys.attemptStarted] = attempt.startedUtcMs
        }
    }

    /** Confirm both the attempt and the latest successful receipt in a single DataStore edit. */
    suspend fun recordCopy(expectedRevision: Long, sourceRevision: Long, receipt: PortableReceipt) {
        context.portableDataStore.edit {
            check(it[Keys.armed] == true && it[Keys.revision] == expectedRevision &&
                it[Keys.recipient] == receipt.recipientFingerprint && it[Keys.signer] == receipt.exporterFingerprint &&
                it[Keys.attemptStatus] == PortableAttemptStatus.UNCONFIRMED.name &&
                it[Keys.attemptSourceRevision] == sourceRevision && it[Keys.attemptStarted] == receipt.createdUtcMs)
            it[Keys.lastCopy] = receipt.createdUtcMs
            it[Keys.lastSourceRevision] = sourceRevision
            it[Keys.lastSnapshot] = receipt.snapshotId
            it[Keys.attemptStatus] = PortableAttemptStatus.COPIED.name
        }
    }

    suspend fun claimRecoveryRole() {
        context.portableDataStore.edit {
            check(it[Keys.publicKey] == null && !AndroidPortableSigner.hasKey()) {
                "Exporter installation cannot hold recovery private key"
            }
            it[Keys.recoveryRole] = true
        }
    }

    suspend fun isRecoveryRole(): Boolean = context.portableDataStore.data.first()[Keys.recoveryRole] == true

    suspend fun forget() {
        context.portableDataStore.edit {
            val nextRevision = Math.addExact(it[Keys.revision] ?: 0L, 1L)
            val recoveryRole = it[Keys.recoveryRole] == true
            it.clear()
            if (recoveryRole) it[Keys.recoveryRole] = true
            it[Keys.revision] = nextRevision
        }
    }
}
