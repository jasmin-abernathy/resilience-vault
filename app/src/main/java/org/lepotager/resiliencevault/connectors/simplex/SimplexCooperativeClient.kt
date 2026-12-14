package org.lepotager.resiliencevault.connectors.simplex

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.lepotager.resiliencevault.BuildConfig
import org.lepotager.resiliencevault.export.ExportSource
import org.lepotager.resiliencevault.export.SelectedExportArchive
import org.lepotager.resiliencevault.export.SelectedExportEntry
import org.lepotager.resiliencevault.panic.AtomicFilePanicStateStore
import org.lepotager.resiliencevault.panic.PanicPhase
import org.lepotager.resiliencevault.panic.PanicStoreReadResult

/** Versioned local Messenger contract; Android authenticates sender UID and signature.
 * No remote transport or data-store access. Explicitly paired signed fork only.
 */
internal class SimplexCooperativeClient(private val context: Context) {
    companion object {
        const val PACKAGE = "chat.simplex.app"
        private const val SERVICE = "chat.simplex.app.vaultbridge.VaultBridgeService"
        private const val SETTINGS = "chat.simplex.app.vaultbridge.VaultBridgeSettingsActivity"
        private const val VERSION = 1
        private const val SNAPSHOT = 2
        private const val ERASE = 3
        private const val CANCEL = 4
        private const val SUCCESS = 1
        private const val REFUSED = 2
        private val eraseDispatchMutex = Mutex()
        fun exportReady() = BuildConfig.SIMPLEX_BRIDGE_READY && BuildConfig.PRODUCTION_CRYPTO_READY &&
            BuildConfig.PORTABLE_BACKGROUND_READY
        fun eraseReady() = exportReady() && BuildConfig.SIMPLEX_COOPERATIVE_ERASE_READY
    }

    private fun trustedUid(): Int {
        val pm = context.packageManager
        check(pm.checkSignatures(context.packageName, PACKAGE) == PackageManager.SIGNATURE_MATCH)
        val uid = pm.getApplicationInfo(PACKAGE, 0).uid
        check(uid != android.os.Process.myUid() && pm.getPackagesForUid(uid)?.toSet() == setOf(PACKAGE))
        return uid
    }

    fun openSettings() {
        check(exportReady())
        trustedUid()
        context.startActivity(Intent().setComponent(ComponentName(PACKAGE, SETTINGS)))
    }

    private data class Reply(val status: Int, val archive: ParcelFileDescriptor?) : Closeable {
        override fun close() { archive?.close() }
    }

    private suspend fun call(operation: Int): Reply = withContext(Dispatchers.Main.immediate) {
        check(if (operation == ERASE) eraseReady() else exportReady())
        val uid = trustedUid()
        val request = UUID.randomUUID().toString()
        val connection = CompletableDeferred<IBinder>()
        val replies = Channel<Reply>(1, onUndeliveredElement = { runCatching { it.close() } })
        val incoming = Messenger(Handler(Looper.getMainLooper()) { msg ->
            // Authenticate before unparcelling an object supplied by another process.
            if (msg.sendingUid != uid || msg.what != operation) return@Handler true
            val data = msg.data
            @Suppress("DEPRECATION")
            val fd = data.getParcelable<ParcelFileDescriptor>("archive")
            if (data.getInt("version") != VERSION || data.getString("request") != request) {
                fd?.close()
            } else {
                val reply = Reply(msg.arg1, fd)
                if (replies.trySend(reply).isFailure) reply.close()
            }
            true
        })
        val serviceConnection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (name == ComponentName(PACKAGE, SERVICE)) connection.complete(binder)
                else connection.completeExceptionally(SecurityException("Unexpected service"))
            }
            override fun onServiceDisconnected(name: ComponentName) {
                connection.completeExceptionally(IllegalStateException("SimpleX disconnected"))
                replies.close()
            }
            override fun onNullBinding(name: ComponentName) {
                connection.completeExceptionally(IllegalStateException("SimpleX unavailable"))
            }
            override fun onBindingDied(name: ComponentName) {
                connection.completeExceptionally(IllegalStateException("SimpleX binding died"))
                replies.close()
            }
        }
        var bound = false
        var outgoing: Messenger? = null
        var received = false
        try {
            bound = context.bindService(Intent().setComponent(ComponentName(PACKAGE, SERVICE)),
                serviceConnection, Context.BIND_AUTO_CREATE)
            check(bound)
            val target = Messenger(withTimeout(10_000) { connection.await() })
            outgoing = target
            target.send(Message.obtain(null, operation).apply {
                replyTo = incoming
                data = Bundle().apply { putInt("version", VERSION); putString("request", request) }
            })
            val response = withTimeout(if (operation == SNAPSHOT) 240_000L else 10_000L) { replies.receive() }
            received = true
            response
        } finally {
            // Cancellation never schedules another operation. In particular, an erase is not retried.
            if (!received && operation == SNAPSHOT) runCatching {
                outgoing?.send(Message.obtain(null, CANCEL).apply {
                    data = Bundle().apply { putInt("version", VERSION); putString("request", request) }
                })
            }
            replies.cancel()
            if (bound) context.unbindService(serviceConnection)
            connection.cancel()
        }
    }

    internal class FreshArchive(private val descriptor: ParcelFileDescriptor) : Closeable {
        private val length = descriptor.statSize
        private var opened = false
        init { require(length in 5..SelectedExportArchive.MAX_SOURCE_BYTES) }
        fun entry() = SelectedExportEntry(ExportSource.SIMPLEX, "simplex-fresh.zip", length,
            {
                check(!opened); opened = true
                openCheckedSimplexZip("simplex-fresh.zip", length,
                    ParcelFileDescriptor.AutoCloseInputStream(descriptor))
            },
            { true }) // read-only descriptor of the fork's unlinked completed attempt
        override fun close() { descriptor.close() }
    }

    suspend fun acquireFreshArchive(): FreshArchive {
        val reply = call(SNAPSHOT)
        try {
            check(reply.status == SUCCESS)
            return FreshArchive(checkNotNull(reply.archive))
        } catch (e: Exception) {
            reply.close()
            throw e
        }
    }

    /** Record intention locally BEFORE calling the fork; process death or missing reply is ambiguous.
     * Never advertise an OS request as proof of actual erasure. Only explicit UI calls this.
     */
    suspend fun requestEmergencyEraseOnce(): SimplexEraseDispatch = eraseDispatchMutex.withLock {
        check(eraseReady())
        val stateRead = AtomicFilePanicStateStore.create(context.applicationContext).read()
        check(SimplexEmergencyDispatchPolicy.destructionAttested(stateRead)) {
            "Local vault key destruction not durably attested"
        }
        val journal = context.getSharedPreferences("simplex_erase_dispatch_v1", Context.MODE_PRIVATE)
        // No retry after ambiguity. The user can still use system app settings.
        if (journal.getString("state", null) != null) return@withLock readEraseDispatch(context)
        check(journal.edit().putString("state", SimplexEraseDispatch.UNCONFIRMED.name).commit())
        val state = try {
            withContext(Dispatchers.IO) {
                call(ERASE).use {
                    if (it.status == REFUSED) SimplexEraseDispatch.REFUSED else SimplexEraseDispatch.UNCONFIRMED
                }
            }
        } catch (_: TimeoutCancellationException) { SimplexEraseDispatch.UNCONFIRMED }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { SimplexEraseDispatch.UNCONFIRMED }
        check(journal.edit().putString("state", state.name).commit())
        state
    }
}

internal enum class SimplexEraseDispatch { NOT_REQUESTED, REFUSED, UNCONFIRMED }

internal fun readEraseDispatch(context: Context): SimplexEraseDispatch {
    val value = context.getSharedPreferences("simplex_erase_dispatch_v1", Context.MODE_PRIVATE)
        .getString("state", null)
    return if (value == null) SimplexEraseDispatch.NOT_REQUESTED else
        SimplexEraseDispatch.entries.firstOrNull { it.name == value } ?: SimplexEraseDispatch.UNCONFIRMED
}
